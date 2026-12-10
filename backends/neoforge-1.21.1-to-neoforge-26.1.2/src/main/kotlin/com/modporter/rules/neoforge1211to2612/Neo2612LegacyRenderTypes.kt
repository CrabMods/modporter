package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** Move custom RenderStateShard render types onto native RenderPipelines after verifying glowing shader inputs. */
internal class Neo2612LegacyRenderTypes(
    private val project: Path,
    private val enabled: Boolean = true,
    private val units: List<CompilationUnit> = emptyList()
) {
    private val modId by lazy { Neo2612ModMetadata.supportOwner(project) }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val calls = unit.findAll(MethodCallExpr::class.java)
        val layer = calls.singleOrNull {
            it.nameAsString == "entityNoOutline" && it.scope.orElse(null)?.toString() == "RenderType" &&
                runCatching { it.resolve().declaringType().qualifiedName }.getOrNull() == "net.minecraft.client.renderer.RenderType"
        } ?: return emptyList()
        val brightness = calls.singleOrNull { call ->
            call.nameAsString == "getBrightness" && call.scope.orElse(null)?.let { scope ->
                scope.toString() == "LightTexture" || scope.toString().endsWith("LegacyLightTexture") ||
                    runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == "net.minecraft.client.renderer.LightTexture"
            } == true
        } ?: return emptyList()
        val ownerFqn = findCustomRenderTypes(units)?.fullyQualifiedName?.orElse(null) ?: return emptyList()
        return listOf {
            layer.setScope(StaticJavaParser.parseExpression(ownerFqn))
            brightness.setScope(StaticJavaParser.parseExpression("net.minecraft.client.renderer.Lightmap"))
            unit.imports.removeIf { it.nameAsString in SHADOW_IMPORTS }
        }
    }

    fun replacement(unit: CompilationUnit): String? {
        if (!enabled) return null
        val ownerId = modId ?: return null
        val decl = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        if (!isCustomRenderTypesClass(decl)) return null
        verifyGlowingShaders(project, ownerId)
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        return requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyCustomRenderTypes.java.template"))
            .bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", pkg)
            .replace("@CLASS@", decl.nameAsString)
            .replace("@MODID@", ownerId)
    }

    companion object {
        const val RULE = "neo2612-legacy-render-pipelines"
        private val SHADOW_IMPORTS = setOf(
            "net.minecraft.client.renderer.LightTexture",
            "net.minecraft.client.renderer.RenderType",
            "net.minecraft.client.renderer.rendertype.RenderType"
        )
        private val SOURCE_SHADERS = mapOf(
            "glowing_shader.vsh" to "6a53034e3e5145472888261681b64f5420aab2f0dc02498fe533ffb041df5af8",
            "glowing_shader.fsh" to "9360471ccf20ca0523882f83546a12fd60fa634ae3ea8cf1d2d2b0b5b9f912f7",
            "glowing_shader.json" to "05c8685492d50f85c34822dff695a1e021d951570ac7d4b44ab83690925ba695"
        )

        private fun isCustomRenderTypesClass(decl: ClassOrInterfaceDeclaration): Boolean {
            if (decl.extendedTypes.none { it.nameAsString == "RenderStateShard" }) return false
            return decl.members.filterIsInstance<ClassOrInterfaceDeclaration>().any { nested ->
                nested.findAll(StringLiteralExpr::class.java).any { it.asString() == "glowing_shader" }
            }
        }

        private fun findCustomRenderTypes(units: List<CompilationUnit>): ClassOrInterfaceDeclaration? = units.asSequence()
            .mapNotNull { it.primaryType.orElse(null) as? ClassOrInterfaceDeclaration }
            .firstOrNull(::isCustomRenderTypesClass)

        private fun verifyGlowingShaders(project: Path, modId: String): Boolean {
            val shaders = project.resolve("src/main/resources/assets/$modId/shaders/core")
            if (!Files.isDirectory(shaders)) return false
            for ((name, expected) in SOURCE_SHADERS) {
                val file = shaders.resolve(name)
                if (!Files.isRegularFile(file)) return false
                val actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)))
                require(actual == expected) { "Legacy glowing shader differs from the reviewed source: $file" }
            }
            return true
        }

        fun cutoutPipeline(project: Path, units: List<CompilationUnit>): String? {
            val decl = findCustomRenderTypes(units) ?: return null
            val fqn = decl.fullyQualifiedName.orElse(null) ?: return null
            val modId = Neo2612ModMetadata.supportOwner(project) ?: return null
            if (!verifyGlowingShaders(project, modId)) return null
            return "$fqn.LEGACY_CUTOUT_BLOCK"
        }
    }
}
