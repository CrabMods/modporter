package com.modporter.rules

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612CreateCatnipServices
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class Neo2612CreateCatnipServicesTest {
    @Test
    fun `a GUI batch that already owns the draw keeps its no argument draw method`() {
        val direct = StaticJavaParser.parseExpression<MethodCallExpr>("element.render(graphics)")
        val batch = direct.clone()
        batch.setScope(NameExpr("preview")).setName("draw")
        batch.arguments.clear()

        Neo2612CreateCatnipServices.submitLegacyElement(direct)
        Neo2612CreateCatnipServices.submitLegacyElement(batch)

        assertEquals("element.submit(graphics)", direct.toString())
        assertEquals("preview.draw()", batch.toString())
    }

    @Test
    fun `fluid render fallback leaves a GUI batch call owned by the GUI rule`() {
        val unit = StaticJavaParser.parse("""
            import net.createmod.catnip.platform.NeoForgeCatnipServices;

            class Animation {
                void draw() {
                    NeoForgeCatnipServices.FLUID_RENDERER.renderFluidBox(fluid, x1, y1, z1, x2, y2, z2, buffer, pose, light, false, true);
                    NeoForgeCatnipServices.FLUID_RENDERER.renderFluidBox(fluid, x1, y1, z1, x2, y2, z2, buffer, pose, light, false, true);
                }
            }
        """.trimIndent())
        LexicalPreservingPrinter.setup(unit)
        val guiBox = unit.findAll(MethodCallExpr::class.java).first()
        val fallback = Neo2612CreateCatnipServices(true) { emptyList() }.plan(unit, ReflectionTypeSolver()) { it === guiBox }

        guiBox.setScope(NameExpr("modporterBlockBatch")).setName("fluidBox")
        guiBox.arguments.removeAt(8)
        guiBox.arguments.removeAt(7)
        fallback.forEach { it() }

        val output = StaticJavaParser.parse(LexicalPreservingPrinter.print(unit))
        val calls = output.findAll(MethodCallExpr::class.java)
        assertEquals(listOf("fluidBox", "renderFluidBox"), calls.map { it.nameAsString })
        assertEquals(listOf(10, 12), calls.map { it.arguments.size })
        assertEquals("modporterBlockBatch", calls[0].scope.orElseThrow().toString())
        assertEquals("net.createmod.catnip.api.client.render.FluidRenderHelper", calls[1].scope.orElseThrow().toString())
        assertFalse(output.imports.any { it.name.identifier == "NeoForgeCatnipServices" })
    }
}
