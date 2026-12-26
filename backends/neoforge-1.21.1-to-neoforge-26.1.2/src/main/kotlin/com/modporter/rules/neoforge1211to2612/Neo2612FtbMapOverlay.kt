package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Collections
import java.util.HexFormat
import java.util.IdentityHashMap

/** Keep map picking traversal while submitting map sprites and FTB Chunks screen overlays in visual order. */
internal class Neo2612FtbMapOverlay(
    private val project: Path,
    private val targetPonderPinned: Boolean,
    private val targetFtbPinned: Boolean
) {
    private val ownerId by lazy {
        requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
            "FTB map overlay requires a mod_id or rootProject.name"
        }
    }
    private val pkg by lazy { "com.modporter.generated.$ownerId.v2612.gui" }
    private var used = false
    private var spriteImport = ""
    private var spriteType = ""
    private var signalSprite = ""
    private val claimedBufferSources = Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())

    fun ownsBufferSource(call: MethodCallExpr): Boolean = call in claimedBufferSources

    fun plan(unit: CompilationUnit): List<() -> Unit>? {
        val primary = unit.primaryType.orElse(null)
        if (targetPonderPinned && primary is ClassOrInterfaceDeclaration && isOverlayManager(primary)) {
            val trains = primary.getMethodsByName("drawTrains").single()
            val signal = trains.findAll(IfStmt::class.java).single { it.condition.toString() == "trainEntry.signalState != SignalState.NOT_WAITING" }
            val renderScope = signal.thenStmt.asBlockStmt().findAll(MethodCallExpr::class.java)
                .single { it.nameAsString == "render" && it.arguments.size == 3 }
                .scope.orElseThrow().toString()
            val spriteSimple = renderScope.substringBefore('.')
            val resolvedImport = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString.endsWith(".$spriteSimple") }?.nameAsString
                ?: "${unit.packageDeclaration.map { it.nameAsString }.orElse("")}.$spriteSimple".trimStart('.')
            spriteImport = "import $resolvedImport;"
            spriteType = spriteSimple
            signalSprite = renderScope
            val action = manager(unit, primary, "$pkg.LegacyMapOverlayLayers", claimedBufferSources)
            used = true
            return listOf(action)
        }
        if (targetPonderPinned && targetFtbPinned && primary is ClassOrInterfaceDeclaration && isFtbOverlay(unit, primary)) {
            return listOf(ftb(unit, primary))
        }
        if (targetFtbPinned && isFtbGuiAccessor(unit)) {
            return listOf(accessor(unit))
        }
        return null
    }

    private fun isOverlayManager(owner: ClassOrInterfaceDeclaration): Boolean =
        owner.getMethodsByName("renderAndPick").size == 1 &&
            owner.getMethodsByName("drawPoints").size == 1 &&
            owner.getMethodsByName("drawTrains").size == 1 &&
            owner.getMethodsByName("renderToggleWidget").size == 1 &&
            owner.findAll(Statement::class.java).any { it.toString() == "graphics.bufferSource().endBatch();" }

    private fun isFtbOverlay(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): Boolean =
        unit.imports.any { it.nameAsString == "${CHUNKS_GUI}LargeMapScreen" } &&
            unit.imports.any { it.nameAsString == "${CHUNKS_GUI}RegionMapPanel" } &&
            owner.getMethodsByName("renderGui").size == 1 &&
            owner.getMethodsByName("renderToggleWidgetAndTooltip").size == 1

    private fun isFtbGuiAccessor(unit: CompilationUnit): Boolean {
        val hasMixin = unit.types.any { decl -> decl.annotations.any { it.nameAsString == "Mixin" } }
        if (!hasMixin) return false
        return unit.findAll(StringLiteralExpr::class.java).any {
            it.asString().startsWith(CHUNKS_GUI) && !it.asString().startsWith("${CHUNKS_GUI}map.")
        }
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val name = "LegacyMapOverlayLayers"
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }
        return mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/$name.java") to
            template.replace("@PACKAGE@", pkg)
                .replace("@SPRITE_IMPORT@", spriteImport)
                .replace("@SPRITE_TYPE@", spriteType)
                .replace("@SIGNAL_SPRITE@", signalSprite))
    }

    companion object {
        const val FTB_CHUNKS = "dev.ftb.mods:ftb-chunks-neoforge"
        const val FTB_LIBRARY = "dev.ftb.mods:ftb-library-neoforge"
        const val TARGET_CHUNKS = "$FTB_CHUNKS:26.1.2.11"
        const val TARGET_LIBRARY = "$FTB_LIBRARY:26.1.2.12"
        private const val CHUNKS_GUI = "dev.ftb.mods.ftbchunks.client.gui."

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

        private fun manager(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, helper: String,
                            claimedBufferSources: MutableSet<MethodCallExpr>): () -> Unit {
            val render = owner.getMethodsByName("renderAndPick").single()
            val points = owner.getMethodsByName("drawPoints").single()
            val trains = owner.getMethodsByName("drawTrains").single()
            val enqueue = render.findAll(MethodCallExpr::class.java).filter { it.nameAsString in setOf("drawTrains", "drawPoints") }
            require(enqueue.size == 2 && enqueue.all { it.arguments.size == 6 })
            val drain = uniqueStatement(render, "graphics.bufferSource().endBatch();")
            claimedBufferSources.addAll(drain.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "bufferSource" && it.arguments.isEmpty() })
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

        private fun ftb(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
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
            val targets = unit.findAll(StringLiteralExpr::class.java).filter {
                it.asString().startsWith(CHUNKS_GUI) && !it.asString().startsWith("${CHUNKS_GUI}map.")
            }
            val guiTypes = unit.findAll(ClassOrInterfaceType::class.java).filter {
                it.asString().startsWith(CHUNKS_GUI) && !it.asString().startsWith("${CHUNKS_GUI}map.")
            }
            return {
                targets.forEach { it.setValue(it.asString().replace(CHUNKS_GUI, "${CHUNKS_GUI}map.")) }
                guiTypes.forEach { type ->
                    type.replace(StaticJavaParser.parseClassOrInterfaceType(type.asString().replace(CHUNKS_GUI, "${CHUNKS_GUI}map.")))
                }
            }
        }
    }
}
