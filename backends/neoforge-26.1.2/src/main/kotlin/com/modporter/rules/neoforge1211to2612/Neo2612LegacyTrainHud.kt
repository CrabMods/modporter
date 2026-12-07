package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.modporter.platforms.neoforge.ResolvedSourceModule
import java.nio.file.Path

/** Preserve the train HUD's artwork and keep the foreground prompt above the direction arrow. */
internal class Neo2612LegacyTrainHud(
    private val project: Path,
    sourceModules: () -> List<ResolvedSourceModule>,
    private val targetPonderPinned: Boolean,
    private val mixins: Neo2612GeneratedMixins
) {
    private val sourceArrowProven by lazy {
        Neo2612LibraryApiSurfaces.matchesSourcePonderClass(sourceModules(), SOURCE_ARROW, SOURCE_ARROW_SHA256)
    }

    fun plan(unit: CompilationUnit): List<() -> Unit>? {
        if (!targetPonderPinned || !isTrainHud(unit) || !sourceArrowProven) return null
        val drawing = planDrawing(unit)
        registerClientConfigMixins()
        return listOf(drawing)
    }

    private fun isTrainHud(unit: CompilationUnit): Boolean {
        val hud = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        val method = hud.getMethodsByName("renderOverlay").singleOrNull() ?: return false
        val body = method.body.orElse(null) ?: return false
        val arrow = body.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "textured" } ?: return false
        return arrow.scope.orElse(null)?.toString() == "PlacementClient" &&
            arrow.arguments.map(Any::toString) == listOf("poseStack", "0", "0", "1", "snappedAngle") &&
            body.statements.any { it.toString() == "int promptSize = (int) displayedPromptSize.getValue(partialTicks);" }
    }

    private fun registerClientConfigMixins() {
        // Catnip 1.0.52 registers these values after NeoForge's config load, and its generic spec rejects decimal TOML values.
        val contracts = listOf(
            Triple("LegacyCatnipClientConfig", "net.createmod.catnip.impl.client.CatnipClient",
                "b8e2786175cd831b99c0a5027be1fd6e242ed3194c22161b002ce312f9a60d54"),
            Triple("LegacyCatnipConfigValue", "net.createmod.catnip.api.config.definition.ConfigValue",
                "0e575a15e4664658d7a79de0a0d005f1bedf5a93395f437413da89a0aeb57ca3"),
            Triple("LegacyCatnipClientConfigFile", "net.createmod.catnip.impl.neoforge.service.NeoForgeCatnipConfigRegistry",
                "749ab966f7d9222b3210cbf5a0bfda06b6a392220dd96eea4f8ee4347e70e286")
        )
        for ((name, target, sha256) in contracts) {
            val template = "/rules/neoforge1211to2612/$name.java.template"
            val source = requireNotNull(javaClass.getResourceAsStream(template)).bufferedReader().use { it.readText() }
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                name, source, target, target.replace('.', '/') + ".class", sha256,
                Neo2612GeneratedMixins.Side.CLIENT, family = "Catnip 1.0.52 client configuration"
            ))
        }
    }

    companion object {
        private const val SOURCE_ARROW = "net.createmod.catnip.placement.PlacementClient"
        private const val TARGET_ARROW = "net.createmod.catnip.impl.client.placement.PlacementClient"
        private const val SOURCE_ARROW_SHA256 = "865121174d3a03241973ea49ad70dbac441cb30858916f51b704200e8a098347"

        internal fun planDrawing(unit: CompilationUnit): () -> Unit {
            val hud = unit.primaryType.orElseThrow() as ClassOrInterfaceDeclaration
            val method = hud.getMethodsByName("renderOverlay").single()
            val body = method.body.orElseThrow()
            val pose = body.findAll(VariableDeclarator::class.java).single { it.nameAsString == "poseStack" }
            require(pose.initializer.orElseThrow().toString() == "graphics.pose()")
            val moves = body.findAll(MethodCallExpr::class.java).filter { it.scope.orElse(null)?.toString() == "poseStack" }
            require(moves.filter { it.nameAsString == "translate" }.map { it.arguments.map(Any::toString) } == listOf(
                listOf("width / 2 - 91", "height - 29", "0"),
                listOf("promptSize / -2f + 91", "-27", "100"),
                listOf("font.width(currentPrompt) / -2f + 82", "-27", "100"),
                listOf("91", "-9", "0")
            ))
            require(moves.single { it.nameAsString == "scale" }.arguments.map(Any::toString) == listOf("0.925f", "0.925f", "1"))
            val arrow = body.findAll(MethodCallExpr::class.java).single { it.nameAsString == "textured" }
            require(arrow.scope.orElseThrow().toString() == "PlacementClient" &&
                arrow.arguments.map(Any::toString) == listOf("poseStack", "0", "0", "1", "snappedAngle"))
            val arrowShift = moves.last { it.nameAsString == "translate" }.parentNode.orElseThrow() as ExpressionStmt
            val arrowDraw = arrow.parentNode.orElseThrow() as ExpressionStmt
            val prompt = body.statements.filterIsInstance<IfStmt>().single { it.condition.toString() == "promptSize > 1" }
            val promptWidth = body.statements[body.statements.indexOf(prompt) - 1]
            require(promptWidth.toString() == "int promptSize = (int) displayedPromptSize.getValue(partialTicks);")
            val outerPop = body.statements.last()
            require(outerPop.toString() == "poseStack.popPose();")
            val imports = unit.imports.associateWith { entry ->
                val name = entry.nameAsString
                when {
                    name == SOURCE_ARROW -> TARGET_ARROW
                    name.startsWith("net.createmod.catnip.animation.") -> name.replace("catnip.animation.", "catnip.api.animation.")
                    name.startsWith("net.createmod.catnip.math.") -> name.replace("catnip.math.", "catnip.api.math.")
                    else -> null
                }
            }.filterValues { it != null }

            return {
                pose.setType("org.joml.Matrix3x2fStack")
                for (move in moves) when (move.nameAsString) {
                    "pushPose" -> move.setName("pushMatrix")
                    "popPose" -> move.setName("popMatrix")
                    "translate", "scale" -> move.arguments.removeLast()
                }
                for ((entry, replacement) in imports) entry.setName(requireNotNull(replacement))
                unit.imports.removeIf { it.nameAsString == "com.mojang.blaze3d.vertex.PoseStack" }

                // Catnip 1.0.52 uses the same atlas and UV calculation as 1.0.87, but its arrow has no Z offset.
                // Give it one stratum above the base (old z=50), and draw the prompt (old z=100) last.
                arrow.setArgument(0, StaticJavaParser.parseExpression("graphics"))
                // The 1.21.1 atlas sampler repeats. Keep negative angles in the same atlas rows with either target sampler.
                arrow.setArgument(4, StaticJavaParser.parseExpression("snappedAngle < 0 ? snappedAngle + 360f : snappedAngle"))
                var index = body.statements.indexOf(arrowShift)
                body.addStatement(index++, StaticJavaParser.parseStatement("graphics.nextStratum();"))
                body.addStatement(index, StaticJavaParser.parseStatement("poseStack.pushMatrix();"))
                body.addStatement(body.statements.indexOf(arrowDraw) + 1, StaticJavaParser.parseStatement("poseStack.popMatrix();"))
                check(promptWidth.remove() && prompt.remove())
                prompt.thenStmt.asBlockStmt().addStatement(0, StaticJavaParser.parseStatement("graphics.nextStratum();"))
                index = body.statements.indexOfFirst { it === outerPop }
                body.addStatement(index, promptWidth)
                body.addStatement(index + 1, prompt)
            }
        }
    }
}
