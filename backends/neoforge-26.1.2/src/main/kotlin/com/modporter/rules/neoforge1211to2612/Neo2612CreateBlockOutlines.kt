package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt

/** Keep Create's synchronous shape walk and its separate world-stage outline draws. */
internal object Neo2612CreateBlockOutlines {
    private const val CONTENT = "com.simibubi.create.content."
    private const val TRACK = CONTENT + "trains.track.TrackBlockOutline"
    private const val CLIPBOARD = CONTENT + "equipment.clipboard.ClipboardValueSettingsHandler"
    private const val CHAIN = CONTENT + "kinetics.chainConveyor.ChainConveyorInteractionHandler"
    private const val EVENT = "net.neoforged.neoforge.client.event.ExtractBlockOutlineRenderStateEvent"
    private const val COLLECTOR = "modporterOutline"
    private const val TRACK_COLOR = "modporterTrackOutlineColor"

    fun planWorldStage(unit: CompilationUnit, matchesSnapshot: () -> Boolean): (() -> Unit)? {
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        val methodName = when (owner.fullyQualifiedName.orElse(null)) {
            TRACK -> "drawCurveSelection"
            CHAIN -> "drawCustomBlockSelection"
            else -> return null
        }
        if (!matchesSnapshot()) return null
        val method = owner.getMethodsByName(methodName).single()
        val line = method.findAll(MethodCallExpr::class.java).single { it.toString() == "RenderType.lines()" }
        val acquisition = line.parentNode.orElseThrow() as MethodCallExpr
        require(acquisition.nameAsString == "getBuffer" && acquisition.scope.orElse(null)?.toString() == "buffer" &&
            acquisition.arguments.singleOrNull() === line)
        // Both audited paths end at LegacyBlockOutline.drawShape, which supplies the target's vertex width.
        return { line.setScope(StaticJavaParser.parseExpression("net.minecraft.client.renderer.rendertype.RenderTypes")) }
    }

    fun plan(method: MethodDeclaration, collectorType: String, matchesSnapshot: () -> Boolean): (() -> Unit)? {
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        val name = owner.fullyQualifiedName.orElse(null)
        val expected = when (name) {
            TRACK, CLIPBOARD -> "drawCustomBlockSelection"
            CHAIN -> "hideVanillaBlockSelection"
            else -> return null
        }
        if (method.nameAsString != expected || !matchesSnapshot()) return null

        val parameter = method.getParameter(0)
        val event = parameter.nameAsString
        val body = method.body.orElseThrow()
        val cancellation = method.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "setCanceled" && it.arguments.size == 1 && it.getArgument(0).toString() == "true"
        }
        val cancelStatement = cancellation.parentNode.orElseThrow() as ExpressionStmt
        val declaration = "$collectorType $COLLECTOR = new $collectorType($event);"
        val suppressed = "if ($collectorType.hasSuppressedVanilla($event)) return;"
        if (name == CHAIN) {
            require(cancelStatement === body.statements.last() && cancellation.scope.orElse(null)?.toString() == event)
            return {
                parameter.setType(EVENT)
                body.addStatement(0, StaticJavaParser.parseStatement(suppressed))
                body.addStatement(body.statements.indexOf(cancelStatement), StaticJavaParser.parseStatement(declaration))
                cancellation.setScope(NameExpr(COLLECTOR))
                cancellation.setName("cancel")
                body.addStatement("$COLLECTOR.submit();")
            }
        }

        val getters = method.findAll(MethodCallExpr::class.java).filter { it.scope.orElse(null)?.toString() == event }
        val target = getters.single { it.nameAsString == "getTarget" && it.arguments.isEmpty() }
        val pose = getters.single { it.nameAsString == "getPoseStack" && it.arguments.isEmpty() }
        val buffer = getters.single { it.nameAsString == "getMultiBufferSource" && it.arguments.isEmpty() }
        val poseName = pose.findAncestor(VariableDeclarator::class.java).orElseThrow().nameAsString
        val bufferVariable = buffer.findAncestor(VariableDeclarator::class.java).orElseThrow()
        val bufferStatement = bufferVariable.findAncestor(ExpressionStmt::class.java).orElseThrow()
        val render = method.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "renderShape" && it.arguments.size == 4 && it.getArgument(1).toString() == poseName &&
                it.getArgument(2).toString() == bufferVariable.nameAsString
        }
        val clipboardGuard = if (name == CLIPBOARD) {
            val guard = cancelStatement.parentNode.orElseThrow() as IfStmt
            val condition = guard.condition as InstanceOfExpr
            require(condition.expression.toString() == event && condition.type.toString() == "net.neoforged.bus.api.ICancellableEvent" &&
                guard.thenStmt === cancelStatement && guard.elseStmt.isEmpty)
            guard
        } else {
            val walk = render.findAncestor(LambdaExpr::class.java).orElseThrow().parentNode.orElseThrow() as MethodCallExpr
            require(walk.nameAsString == "walkShapes" && cancellation.findAncestor(LambdaExpr::class.java).orElseThrow() === walk.getArgument(2) &&
                cancellation.scope.orElse(null)?.toString() == event)
            null
        }
        val directRenderer = if (name == TRACK) owner.getMethodsByName("renderShape").single() else null
        return {
            parameter.setType(EVENT)
            target.setName("getHitResult")
            check(pose.replace(StaticJavaParser.parseExpression("new com.mojang.blaze3d.vertex.PoseStack()")))
            check(bufferStatement.replace(StaticJavaParser.parseStatement(declaration)))
            body.addStatement(0, StaticJavaParser.parseStatement(suppressed))
            val shape = render.getArgument(0).toString()
            val valid = render.getArgument(3).toString()
            check(render.replace(StaticJavaParser.parseExpression(
                "$COLLECTOR.transformedShape($poseName, $shape, $TRACK.$TRACK_COLOR($valid))"
            )))
            if (clipboardGuard != null) {
                check(clipboardGuard.replace(StaticJavaParser.parseStatement("$COLLECTOR.cancel(true);")))
            } else {
                cancellation.setScope(NameExpr(COLLECTOR))
                cancellation.setName("cancel")
            }
            body.addStatement("$COLLECTOR.submit();")
            if (directRenderer != null) {
                val (shapeArg, poseArg, bufferArg, validArg) = directRenderer.parameters.map { it.nameAsString }
                directRenderer.setBody(StaticJavaParser.parseBlock(
                    "{ $collectorType.drawShape($poseArg, $bufferArg, $shapeArg, $TRACK_COLOR($validArg)); }"
                ))
                owner.addMember(StaticJavaParser.parseMethodDeclaration("""
                    public static int $TRACK_COLOR(Boolean valid) {
                        if (valid == null) return net.minecraft.util.ARGB.colorFromFloat(.4F, 0F, 0F, 0F);
                        if (valid) return net.minecraft.util.ARGB.colorFromFloat(.4F, 1F, 1F, 1F);
                        return net.minecraft.util.ARGB.colorFromFloat(.4F, 1F, .25F, .125F);
                    }
                """.trimIndent()))
            }
        }
    }
}
