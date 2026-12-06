package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** Move Create's render states onto native pipelines after proving the old glowing shader's inputs. */
internal class Neo2612CreateRenderTypes(private val project: Path, private val enabled: Boolean) {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled || unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null) != SHADOW_HELPER) return emptyList()
        val calls = unit.findAll(MethodCallExpr::class.java)
        val layer = calls.single { it.nameAsString == "entityNoOutline" && it.scope.orElseThrow().toString() == "RenderType" }
        val brightness = calls.single { it.nameAsString == "getBrightness" && it.scope.orElse(null)?.toString() == "LightTexture" }
        require(layer.resolve().declaringType().qualifiedName == "net.minecraft.client.renderer.RenderType" &&
            brightness.resolve().declaringType().qualifiedName == "net.minecraft.client.renderer.LightTexture")
        return listOf {
            layer.setScope(StaticJavaParser.parseExpression(OWNER))
            brightness.setScope(StaticJavaParser.parseExpression("net.minecraft.client.renderer.Lightmap"))
            unit.imports.removeIf { it.nameAsString in SHADOW_IMPORTS }
        }
    }

    fun replacement(unit: CompilationUnit): String? {
        if (!enabled || unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null) != OWNER) return null
        val shaders = project.resolve("src/main/resources/assets/create/shaders/core")
        for ((name, expected) in SOURCE_SHADERS) {
            val file = shaders.resolve(name)
            val actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)))
            require(actual == expected) { "Create's legacy glowing shader differs from the reviewed source: $file" }
        }
        return requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyCreateRenderTypes.java.template"))
            .bufferedReader().use { it.readText() }
    }

    companion object {
        const val RULE = "neo2612-create-render-pipelines"
        private const val OWNER = "com.simibubi.create.foundation.render.RenderTypes"
        private const val SHADOW_HELPER = "com.simibubi.create.foundation.render.ShadowRenderHelper"
        private val SHADOW_IMPORTS = setOf("net.minecraft.client.renderer.LightTexture", "net.minecraft.client.renderer.RenderType",
            "net.minecraft.client.renderer.rendertype.RenderType")
        private val SOURCE_SHADERS = mapOf(
            "glowing_shader.vsh" to "6a53034e3e5145472888261681b64f5420aab2f0dc02498fe533ffb041df5af8",
            "glowing_shader.fsh" to "9360471ccf20ca0523882f83546a12fd60fa634ae3ea8cf1d2d2b0b5b9f912f7",
            "glowing_shader.json" to "05c8685492d50f85c34822dff695a1e021d951570ac7d4b44ab83690925ba695"
        )
    }
}
