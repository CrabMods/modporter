package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.TryStmt
import java.nio.file.Path

/** Preserve radial selection, sector transforms, and block entity state across GUI extraction. */
internal class Neo2612LegacyWrenchMenu(
    private val project: Path,
    private val targetPonderPinned: Boolean,
    private val mixins: Neo2612GeneratedMixins
) {
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.gui" }
    private val helper get() = "$pkg.LegacyWrenchMenu"
    private var used = false

    fun plan(unit: CompilationUnit): List<() -> Unit>? {
        if (!targetPonderPinned || !isWrenchMenu(unit)) return null
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        val scroll = owner.findAll(FieldAccessExpr::class.java).single { it.toString() == "PonderGuiTextures.ICON_SCROLL" }
        val window = window(owner.getMethodsByName("renderWindow").single().body.orElseThrow())
        val sectors = sectors(owner.getMethodsByName("renderRadialSectors").single().body.orElseThrow())
        val direction = owner.getMethodsByName("renderDirectionIndicator").single()
        require(direction.body.orElseThrow().findAll(MethodCallExpr::class.java).count { it.nameAsString == "addVertex" } == 6)
        val release = owner.getMethodsByName("keyReleased").single()
        val click = owner.getMethodsByName("mouseClicked").single()
        val key = input(release, "net.minecraft.client.input.KeyEvent", listOf("code", "scanCode", "modifiers"))
        val mouse = input(click, "net.minecraft.client.input.MouseButtonEvent", listOf("pMouseX", "pMouseY", "pButton"), "boolean doubleClick")
        val imports = mapOf(
            "net.createmod.catnip.gui.UIRenderHelper" to "net.createmod.catnip.api.client.gui.UIRenderHelper",
            "net.createmod.catnip.gui.element.RenderElement" to "net.createmod.catnip.api.client.gui.element.RenderElement",
            "net.createmod.catnip.registry.RegisteredObjectsHelper" to "net.createmod.catnip.api.registry.RegisteredObjectsHelper"
        )
        mixins.register(project, Neo2612GeneratedMixins.Mixin(
            "LegacyWrenchPreviewContext", template("LegacyWrenchPreviewContext").replace("@HELPER@", helper),
            "net.minecraft.client.gui.GuiGraphicsExtractor", "net/minecraft/client/gui/GuiGraphicsExtractor.java",
            "5dc724e2ba65106e86634276c20da932a6b33a9aa59c31a59069d5981fe453cc",
            Neo2612GeneratedMixins.Side.CLIENT, family = "Legacy radial preview extraction"
        ))
        used = true
        return listOf({
            // Catnip ships the same scroll tile at the same indices in its widgets texture.
            scroll.setScope(StaticJavaParser.parseExpression("net.createmod.catnip.api.client.gui.texture.CatnipGuiTextures"))
            unit.imports.removeIf { it.nameAsString in setOf("net.createmod.ponder.enums.PonderGuiTextures",
                "net.createmod.ponder.impl.client.gui.element.PonderGuiTextures") }
            window()
            sectors()
            direction.setBody(StaticJavaParser.parseBlock("{ $helper.indicator(graphics, theta, innerRadius); }"))
            key()
            mouse()
            unit.imports.removeIf { it.nameAsString in REMOVED_IMPORTS }
            unit.imports.forEach { imported -> imports[imported.nameAsString]?.let { imported.setName(it) } }
        })
    }

    private fun window(body: BlockStmt): () -> Unit {
        val pose = body.pose("ms")
        val moves = body.callsOn("ms")
        require(moves.map(Any::toString) == listOf("ms.pushPose()", "ms.translate(x, y, 0)", "ms.popPose()"))
        val flag = body.statements.filterIsInstance<IfStmt>().single {
            it.condition.toString() == "Mth.length(mouseOffsetX, mouseOffsetY) > innerRadius - 5"
        }
        val selection = flag.thenStmt.asBlockStmt()
        val theta = selection.statements.first()
        require(theta.toString() == "double theta = Mth.atan2(mouseOffsetX, mouseOffsetY);")
        val indicator = selection.statements.last()
        val rings = body.statements.single { it.toString() == "renderRadialSectors(graphics);" }
        val oldBlend = body.callsOn("RenderSystem")
        require(oldBlend.map(Any::toString) == listOf("RenderSystem.enableBlend()", "RenderSystem.defaultBlendFunc()"))
        val icons = body.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "render" && it.scope.orElse(null)?.toString()?.startsWith("icon") == true
        }
        require(indicator.toString() == "renderDirectionIndicator(graphics, theta);" && icons.size == 4)
        return {
            pose.setType("org.joml.Matrix3x2fStack")
            moves[0].setName("pushMatrix")
            moves[1].arguments.removeLast()
            moves[2].setName("popMatrix")
            oldBlend.forEach { check(it.statement().remove()) }
            body.statements.addBefore(StaticJavaParser.parseStatement("boolean drawIndicator = ${flag.condition};"), flag)
            body.statements.addBefore(StaticJavaParser.parseStatement("double theta = 0;"), flag)
            flag.setCondition(NameExpr("drawIndicator"))
            selection.statements[0] = StaticJavaParser.parseStatement("theta = Mth.atan2(mouseOffsetX, mouseOffsetY);")
            check(indicator.remove())
            // The old pointer was drawn first at z=15, above the rings at z=0 and dividers at z=10.
            body.statements.addAfter(StaticJavaParser.parseStatement("if (drawIndicator) renderDirectionIndicator(graphics, theta);"), rings)
            icons.forEach { it.setName("submit") }
        }
    }

    private fun sectors(body: BlockStmt): () -> Unit {
        val pose = body.pose("poseStack")
        val operations = body.callsOn("poseStack")
        val pushes = operations.filter { it.nameAsString == "pushPose" }
        val pops = operations.filter { it.nameAsString == "popPose" }
        val depth = operations.filter { it.nameAsString == "translate" }
        require(pushes.size == 3 && pops.size == 3 && depth.map(Any::toString) == listOf(
            "poseStack.translate(0, 0, 100)", "poseStack.translate(0, 0, 50)", "poseStack.translate(0, -innerRadius - 20, 10)"))
        val transforms = body.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "rotateZDegrees" && it.scope.orElse(null)?.toString()?.startsWith("TransformStack.of(poseStack)") == true
        }
        require(transforms.map { it.getArgument(0).toString() } == listOf("-i * sectorAngle", "sectorAngle / 2", "sectorAngle"))
        val preview = body.findAll(TryStmt::class.java).single()
        val restore = preview.tryBlock.statements.last()
        require(restore.toString() == "blockEntity.setLevel(previousLevel);" && preview.tryBlock.statements.size == 4)
        val draw = preview.tryBlock.statements[2].asExpressionStmt().expression.asMethodCallExpr()
        require(draw.nameAsString == "render" && draw.arguments.map(Any::toString) == listOf("graphics"))
        val failure = preview.catchClauses.single().body
        val exit = failure.statements.last()
        require(exit.isReturnStmt && exit.asReturnStmt().expression.isEmpty)
        return {
            pose.setType("org.joml.Matrix3x2fStack")
            pushes.forEach { it.setName("pushMatrix") }
            pops.forEach { it.setName("popMatrix") }
            depth.take(2).forEach { check(it.statement().remove()) }
            depth.last().arguments.removeLast()
            transforms.forEachIndexed { index, expression ->
                val rotate = "poseStack.rotate((${expression.getArgument(0)}) * Mth.DEG_TO_RAD);"
                val replacement = if (index == 0) "{ poseStack.translate(0, -(sectorWidth / 2f + innerRadius)); $rotate }" else rotate
                check(expression.statement().replace(StaticJavaParser.parseStatement(replacement)))
            }
            draw.setName("submit")
            draw.setArgument(0, StaticJavaParser.parseExpression("$helper.previewContext(graphics)"))
            // Catnip extracts the block entity before queueing its PIP. Restore both fields, including on failure.
            val tryBlock = preview.tryBlock
            val drawText = tryBlock.statements[2].toString()
            val setLevel = tryBlock.statements[1].toString()
            check(restore.remove() && tryBlock.statements[2].remove() && tryBlock.statements[1].remove())
            tryBlock.addStatement("BlockState previousState = blockEntity.getBlockState();")
            tryBlock.addStatement(StaticJavaParser.parseStatement("""
                try {
                    $setLevel
                    $drawText
                } finally {
                    try {
                        if (blockEntity.getBlockState() != previousState) blockEntity.setBlockState(previousState);
                    } finally {
                        blockEntity.setLevel(previousLevel);
                    }
                }
            """.trimIndent()))
            failure.statements.addBefore(StaticJavaParser.parseStatement("poseStack.popMatrix();"), exit)
            failure.statements.addBefore(StaticJavaParser.parseStatement("poseStack.popMatrix();"), exit)
        }
    }

    private fun input(method: MethodDeclaration, eventType: String, parameters: List<String>, extra: String? = null): () -> Unit {
        require(method.parameters.map { it.nameAsString } == parameters)
        val body = method.body.orElseThrow()
        val superCall = body.findAll(MethodCallExpr::class.java).single { it.scope.orElse(null)?.isSuperExpr == true }
        val keyLookup = if (extra == null) body.findAll(MethodCallExpr::class.java).single { it.toString() == "InputConstants.getKey(code, scanCode)" } else null
        return {
            method.setParameters(NodeList(StaticJavaParser.parseParameter("$eventType event")))
            if (extra != null) method.parameters.add(StaticJavaParser.parseParameter(extra))
            keyLookup?.setArguments(NodeList(NameExpr("event")))
            if (extra != null) body.addStatement(0, StaticJavaParser.parseStatement("int pButton = event.button();"))
            superCall.setArguments(NodeList(NameExpr("event")))
            if (extra != null) superCall.addArgument(NameExpr("doubleClick"))
        }
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        return mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyWrenchMenu.java") to
            template("LegacyWrenchMenu").replace("@PACKAGE@", pkg))
    }

    private fun template(name: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
        .bufferedReader().use { it.readText() }
    private fun BlockStmt.pose(name: String) = findAll(VariableDeclarator::class.java).single {
        it.nameAsString == name && it.typeAsString == "PoseStack" && it.initializer.orElse(null)?.toString() == "graphics.pose()"
    }
    private fun BlockStmt.callsOn(name: String) = findAll(MethodCallExpr::class.java).filter { it.scope.orElse(null)?.toString() == name }
    private fun MethodCallExpr.statement() = parentNode.orElseThrow() as ExpressionStmt

    companion object {
        private val REMOVED_IMPORTS = setOf("org.joml.Matrix4f", "com.mojang.blaze3d.systems.RenderSystem",
            "com.mojang.blaze3d.vertex.BufferBuilder", "com.mojang.blaze3d.vertex.DefaultVertexFormat",
            "com.mojang.blaze3d.vertex.PoseStack", "com.mojang.blaze3d.vertex.Tesselator", "com.mojang.blaze3d.vertex.VertexFormat",
            "com.mojang.blaze3d.vertex.BufferUploader", "net.minecraft.client.renderer.GameRenderer",
            "dev.engine_room.flywheel.lib.transform.TransformStack")

        fun isWrenchMenu(unit: CompilationUnit): Boolean {
            val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
            if (owner.getMethodsByName("renderWindow").isEmpty() ||
                owner.getMethodsByName("renderRadialSectors").isEmpty() ||
                owner.getMethodsByName("renderDirectionIndicator").isEmpty()
            ) return false
            return owner.findAll(FieldAccessExpr::class.java).any { it.toString() == "PonderGuiTextures.ICON_SCROLL" }
        }
    }
}
