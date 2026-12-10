package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.modporter.core.transforms.build.BuildSystemPass
import java.nio.file.Path

/** The canonical 1.21.1 generated MMLib fluid renderer carries its shader tint on each 26.1.2 sprite draw. */
internal object Neo2612LegacyFluidTint {
    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        if (!pkg.startsWith("com.modporter.generated.") || !pkg.endsWith(".compat") ||
            unit.getClassByName("RenderUtils").isEmpty || unit.findAll(MethodCallExpr::class.java).none { it.nameAsString == "setColor" }) return emptyList()
        require(pkg == "com.modporter.generated.${Neo2612Datagen().modId(project)}.compat") {
            "Legacy fluid renderer needs the owning mod's generated compatibility package: $pkg"
        }
        val expected = StaticJavaParser.parse(BuildSystemPass.legacyRenderUtilsShim(pkg))
        require(unit.toString().replace("\r\n", "\n") == expected.toString().replace("\r\n", "\n")) {
            "Legacy fluid tint transport needs the unchanged canonical BuildSystemPass.legacyRenderUtilsShim source: $pkg.RenderUtils"
        }
        val method = unit.getClassByName("RenderUtils").orElseThrow().getMethodsByName("renderFluidStack").single()
        val color = method.findAll(MethodCallExpr::class.java).single { it.nameAsString == "setColor" && it.getArgument(0).toString() == "red" }
        val draw = method.findAll(MethodCallExpr::class.java).single { it.nameAsString == "blit" }
        val obsolete = method.findAll(VariableDeclarator::class.java).filter { it.nameAsString in setOf("alpha", "red", "green", "blue", "zOffset") }
            .map { it.findAncestor(ExpressionStmt::class.java).orElseThrow() }
        val alphaFallback = method.findAll(IfStmt::class.java).single { it.condition.toString() == "alpha <= 0.0F" }
        return listOf({
            // The ordinary GUI API rule must already have proved z=0 across every caller and kept argument order.
            check(draw.nameAsString == "blitSprite" && draw.arguments.size == 6 &&
                draw.getArgument(0).toString() == "net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED") {
                "Legacy fluid renderer needs the proven zero-depth sprite draw transport"
            }
            check(color.parentNode.orElseThrow().replace(StaticJavaParser.parseStatement(
                "tint = (tint & 0xFF000000) == 0 ? tint | 0xFF000000 : tint;")))
            obsolete.forEach { check(it.remove()) }
            check(alphaFallback.remove())
            draw.addArgument(NameExpr("tint"))
        })
    }
}
