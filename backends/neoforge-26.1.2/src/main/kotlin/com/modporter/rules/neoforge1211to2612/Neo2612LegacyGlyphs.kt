package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.IfStmt
import java.nio.file.Path

/** Keep the default face, flap widths, and glyph draw positions on the target font's glyph and effect interfaces. */
internal class Neo2612LegacyGlyphs(private val project: Path, private val widenings: Neo2612AccessWidenings) {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return emptyList()
        if (isFlapDisplay(type)) {
            widen("provider", "Lnet/minecraft/client/gui/Font\$Provider;", "Legacy default glyph and white effect selection")
            return listOf(flaps(unit, type))
        }
        if (isNixieDisplay(type)) {
            widen("provider", "Lnet/minecraft/client/gui/Font\$Provider;", "Legacy default glyph and white effect selection")
            return listOf(nixie(unit, type))
        }
        return emptyList()
    }

    private fun isNixieDisplay(type: ClassOrInterfaceDeclaration): Boolean {
        val method = type.getMethodsByName("drawInWorldString").singleOrNull() ?: return false
        val glyph = method.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == "texturedglyph" } ?: return false
        val end = method.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "endBatch" } ?: return false
        return glyph.initializer.orElse(null)?.toString() == "fontRenderer.getFontSet(Style.DEFAULT_FONT).whiteGlyph()" &&
            end.arguments.singleOrNull()?.toString() == "texturedglyph.renderType(Font.DisplayMode.NORMAL)"
    }

    private fun isFlapDisplay(type: ClassOrInterfaceDeclaration): Boolean {
        val output = type.members.filterIsInstance<ClassOrInterfaceDeclaration>()
            .singleOrNull { it.nameAsString == "FlapDisplayRenderOutput" } ?: return false
        val render = type.getMethodsByName("renderSafe").singleOrNull() ?: return false
        val fontSet = render.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == "fontSet" } ?: return false
        val whiteGlyph = render.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == "texturedglyph" } ?: return false
        val end = render.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "endBatch" } ?: return false
        return fontSet.initializer.orElse(null)?.toString() == "fontRenderer.getFontSet(Style.DEFAULT_FONT)" &&
            whiteGlyph.initializer.orElse(null)?.toString() == "fontSet.whiteGlyph()" &&
            end.arguments.singleOrNull()?.toString() == "texturedglyph.renderType(Font.DisplayMode.NORMAL)" &&
            output.getMethodsByName("getFontSet").size == 1 &&
            output.getMethodsByName("accept").size == 1 &&
            output.getMethodsByName("finish").size == 1
    }

    private fun widen(field: String, descriptor: String, reason: String) {
        val target = requireNotNull(Neo2612AccessTransformers.targetMembers('F', FONT, field).singleOrNull())
        require(target.descriptor == descriptor) { "The legacy font adapter needs an exact $FONT.$field field" }
        if (target.access != "public") widenings.record(project, Neo2612AccessWidenings.Entry("public $FONT $field", reason))
    }

    private fun nixie(unit: CompilationUnit, type: ClassOrInterfaceDeclaration): () -> Unit {
        val method = type.getMethodsByName("drawInWorldString").single()
        val glyph = method.findAll(VariableDeclarator::class.java).single { it.nameAsString == "texturedglyph" }
        val end = method.findAll(MethodCallExpr::class.java).single { it.nameAsString == "endBatch" }
        return {
            check(glyph.parentNode.orElseThrow().parentNode.orElseThrow().remove())
            end.setArgument(0, StaticJavaParser.parseExpression(whiteRenderType("fontRenderer")))
            unit.imports.removeIf { it.nameAsString == "net.minecraft.client.gui.font.glyphs.BakedGlyph" || it.nameAsString == "net.minecraft.network.chat.Style" }
        }
    }

    private fun flaps(unit: CompilationUnit, type: ClassOrInterfaceDeclaration): () -> Unit {
        widen("random", "Lnet/minecraft/util/RandomSource;", "Legacy flap display obfuscation uses the font's random source")
        val output = type.members.filterIsInstance<ClassOrInterfaceDeclaration>().single { it.nameAsString == "FlapDisplayRenderOutput" }
        val render = type.getMethodsByName("renderSafe").single()
        val fontSet = render.findAll(VariableDeclarator::class.java).single { it.nameAsString == "fontSet" }
        val whiteGlyph = render.findAll(VariableDeclarator::class.java).single { it.nameAsString == "texturedglyph" }
        val end = render.findAll(MethodCallExpr::class.java).single { it.nameAsString == "endBatch" }

        val accept = output.getMethodsByName("accept").single().body.orElseThrow()
        val local = accept.findAll(VariableDeclarator::class.java).single { it.nameAsString == "fontset" }
        val metrics = accept.findAll(VariableDeclarator::class.java).single { it.nameAsString == "glyphinfo" }
        val baked = accept.findAll(VariableDeclarator::class.java).single { it.nameAsString == "bakedglyph" }
        val draw = accept.statements.filterIsInstance<IfStmt>().single { it.condition.toString() == "isNotEmpty(bakedglyph)" }
        val metricStatement = metrics.parentNode.orElseThrow().parentNode.orElseThrow()
        val finish = output.getMethodsByName("finish").single().body.orElseThrow()
        val effectStatements = finish.statements.filter {
            it.toString().startsWith("BakedGlyph bakedglyph = getFontSet().whiteGlyph()") ||
                it.toString().startsWith("VertexConsumer vertexconsumer = bufferSource.getBuffer(renderTypeOf(bakedglyph))") ||
                it.toString().startsWith("bakedglyph.renderEffect(")
        }
        require(effectStatements.size == 3 && metrics.initializer.orElseThrow().toString() == "fontset.getGlyphInfo(glyph, false)")
        val font = output.getMethodsByName("getFontSet").single()
        val obsolete = output.getMethodsByName("renderTypeOf") + output.getMethodsByName("isNotEmpty")
        return {
            check(fontSet.parentNode.orElseThrow().parentNode.orElseThrow().remove())
            check(whiteGlyph.parentNode.orElseThrow().parentNode.orElseThrow().remove())
            end.setArgument(0, StaticJavaParser.parseExpression(whiteRenderType("fontRenderer")))
            font.setName("defaultGlyphs")
            font.setType("net.minecraft.client.gui.GlyphSource")
            font.setBody(StaticJavaParser.parseBlock("{ return Minecraft.getInstance().font.provider.glyphs(Style.EMPTY.getFont()); }"))
            local.setType("net.minecraft.client.gui.GlyphSource")
            local.setInitializer("defaultGlyphs()")
            accept.addStatement(accept.statements.indexOfFirst { it === metricStatement }, StaticJavaParser.parseStatement("int widthGlyph = glyph;"))
            metrics.setInitializer("fontset.getGlyph(glyph).info()")
            baked.setInitializer("style.isObfuscated() && glyph != 32 ? fontset.getRandomGlyph(Minecraft.getInstance().font.random, widthGlyph) : fontset.getGlyph(glyph)")
            check(draw.replace(StaticJavaParser.parseBlock("""
                {
                    var renderedGlyph = bakedglyph.createGlyph(x, 0, net.minecraft.util.ARGB.colorFromFloat(a, red, green, blue),
                        0, Style.EMPTY.withItalic(style.isItalic()), 0, 0);
                    if (renderedGlyph != null) {
                        renderedGlyph.render(pose, bufferSource.getBuffer(renderedGlyph.renderType(Font.DisplayMode.NORMAL, false)), light, false);
                    }
                }
            """.trimIndent())))
            val effect = StaticJavaParser.parseBlock("""
                {
                    var renderedEffect = Minecraft.getInstance().font.provider.effect().createEffect(-1f, 9f, section.size, -2f, 0.01f,
                        net.minecraft.util.ARGB.colorFromFloat(a, r, g, b), 0, 0);
                    renderedEffect.render(pose, bufferSource.getBuffer(renderedEffect.renderType(Font.DisplayMode.NORMAL, false)), light, false);
                }
            """.trimIndent())
            val first = effectStatements.first().asExpressionStmt()
            check(first.replace(effect))
            effectStatements.drop(1).forEach { check(it.remove()) }
            obsolete.forEach { check(it.remove()) }
            unit.imports.removeIf { it.nameAsString in setOf("net.minecraft.client.gui.font.FontSet",
                "net.minecraft.client.gui.font.glyphs.EmptyGlyph", "com.mojang.blaze3d.vertex.VertexConsumer") }
        }
    }

    private fun whiteRenderType(font: String) =
        "$font.provider.effect().createEffect(0, 0, 0, 0, 0, -1, 0, 0).renderType(Font.DisplayMode.NORMAL, false)"

    private companion object {
        const val FONT = "net.minecraft.client.gui.Font"
    }
}
