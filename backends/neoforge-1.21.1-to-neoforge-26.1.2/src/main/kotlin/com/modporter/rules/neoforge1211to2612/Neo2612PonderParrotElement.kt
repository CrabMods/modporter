package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.stmt.Statement
import com.modporter.platforms.neoforge.ResolvedSourceModule
import java.nio.file.Path

/** Submit custom Ponder parrot elements through the target Ponder scene pass. */
internal class Neo2612PonderParrotElement(
    @Suppress("UNUSED_PARAMETER") project: Path,
    sourceModules: () -> List<ResolvedSourceModule>,
    private val targetPonderPinned: Boolean
) {
    private val sourcePonderProven by lazy {
        Neo2612LibraryApiSurfaces.matchesSourcePonderClass(
            sourceModules(),
            PARROT_IMPL,
            SOURCE_PARROT_HASH
        )
    }

    fun replacement(source: CompilationUnit): String? {
        if (!targetPonderPinned) return null
        if (source.imports.none { !it.isAsterisk && !it.isStatic && it.nameAsString == PARROT_IMPL }) return null
        val parrot = source.findAll(ClassOrInterfaceDeclaration::class.java).singleOrNull { decl ->
            decl.extendedTypes.any { it.nameAsString == "ParrotElementImpl" }
        } ?: return null
        val render = parrot.getMethodsByName("renderLast").singleOrNull() ?: return null
        if (render.parameters.map { it.typeAsString } != listOf("PonderLevel", "MultiBufferSource", "GuiGraphics", "float", "float")) {
            return null
        }
        require(sourcePonderProven) { "Source Ponder ParrotElementImpl differs from the reviewed API" }
        return transport(source)
    }

    companion object {
        const val RULE = "neo2612-ponder-parrot-element"
        private const val PARROT_IMPL = "net.createmod.ponder.foundation.element.ParrotElementImpl"
        private const val SOURCE_PARROT_HASH = "e0aa756649c684ad2e0b406745a8132aa6675fa0f140b8392ee0b39f652c916f"
        private val REMOVED_IMPORTS = setOf(
            "net.minecraft.client.gui.GuiGraphics",
            "net.minecraft.client.resources.model.BakedModel",
            "net.minecraft.world.entity.LivingEntity"
        )

        internal fun transport(source: CompilationUnit): String {
            val unit = source.clone()
            // This scene is rendered independently of the regular API member replacements.
            unit.findAll(FieldAccessExpr::class.java).filter { it.toString() == "Items.CHAIN" }.forEach { it.setName("IRON_CHAIN") }
            val parrot = unit.findAll(ClassOrInterfaceDeclaration::class.java).single { decl ->
                decl.extendedTypes.any { it.nameAsString == "ParrotElementImpl" }
            }
            val render = parrot.getMethodsByName("renderLast").single()
            require(render.parameters.map { it.toString() } ==
                listOf("PonderLevel world", "MultiBufferSource buffer", "GuiGraphics graphics", "float fade", "float pt"))
            val body = render.body.orElseThrow()
            val statements = body.statements
            val legacyPose = statements.first()
            require(legacyPose.toString() == "PoseStack poseStack = graphics.pose();")
            val model = statements.single { it.toString().startsWith("BakedModel bakedmodel = ") }
            val wrenchDraw = statements[statements.indexOf(model) + 1]
            require(wrenchDraw.toString().endsWith("lightCoordsFromFade(fade), OverlayTexture.NO_OVERLAY, bakedmodel);"))
            val parrotDraw = statements.single {
                it.toString() == "entityrenderermanager.render(entity, 0, 0, 0, 0, pt, poseStack, buffer, lightCoordsFromFade(fade));"
            }
            fun replace(statement: Statement, vararg replacement: String) {
                val index = statements.indexOf(statement)
                statements.removeAt(index)
                replacement.forEachIndexed { offset, text -> statements.add(index + offset, StaticJavaParser.parseStatement(text)) }
            }

            // Ponder 1.0.52's AnimatedSceneElementBase applies the fade to this pose before calling the override.
            // Its ParrotElementImpl extracts and submits to the scene's collector with the scene's camera.
            render.parameters.removeAt(2)
            listOf(
                "net.minecraft.client.renderer.SubmitNodeCollector collector",
                "net.minecraft.client.Camera camera",
                "net.minecraft.client.renderer.state.level.CameraRenderState cameraState",
                "PoseStack poseStack"
            ).forEachIndexed { offset, parameter -> render.parameters.add(2 + offset, StaticJavaParser.parseParameter(parameter)) }
            check(legacyPose.remove())
            replace(
                model,
                "var wrenchState = new net.minecraft.client.renderer.item.ItemStackRenderState();",
                "Minecraft.getInstance().getItemModelResolver().updateForTopItem(wrenchState, wrench.getItem(), ItemDisplayContext.GROUND, world, null, 0);"
            )
            replace(wrenchDraw, "wrenchState.submit(poseStack, collector, lightCoordsFromFade(fade), OverlayTexture.NO_OVERLAY, 0);")
            replace(
                parrotDraw,
                "var parrotState = entityrenderermanager.extractEntity(entity, pt);",
                "parrotState.lightCoords = lightCoordsFromFade(fade);",
                "entityrenderermanager.submit(parrotState, cameraState, 0, 0, 0, poseStack, collector);"
            )

            unit.imports.removeIf { it.nameAsString in REMOVED_IMPORTS }
            for (entry in unit.imports) {
                val name = entry.nameAsString
                val moved = when {
                    name.startsWith("net.createmod.ponder.api.") -> name.replace("ponder.api.", "ponder.api.client.")
                    name.startsWith("net.createmod.ponder.foundation.") -> name.replace("ponder.foundation.", "ponder.impl.client.")
                    name.startsWith("net.createmod.catnip.math.") -> name.replace("catnip.math.", "catnip.api.math.")
                    else -> continue
                }
                entry.setName(moved)
            }
            return unit.toString()
        }
    }
}
