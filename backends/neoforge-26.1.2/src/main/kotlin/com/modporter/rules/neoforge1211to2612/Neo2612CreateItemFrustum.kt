package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import java.nio.file.Path

/** Keep Create's item culling on the camera's active or captured frustum. */
internal class Neo2612CreateItemFrustum(private val project: Path, private val enabled: Boolean,
                                       private val mixins: Neo2612GeneratedMixins) {
    fun retires(unit: CompilationUnit): Boolean {
        if (!enabled || unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null) != ACCESSOR) return false
        val type = unit.getType(0).asClassOrInterfaceDeclaration()
        require(type.getAnnotationByName("Mixin").orElseThrow().toString() == "@Mixin(LevelRenderer.class)")
        val fields = mapOf("create\$getCullingFrustum" to "cullingFrustum", "create\$getCapturedFrustum" to "capturedFrustum")
        require(type.methods.size == fields.size && type.methods.all {
            it.typeAsString == "Frustum" && it.parameters.isEmpty() &&
                it.getAnnotationByName("Accessor").orElseThrow().toString() == "@Accessor(\"${fields[it.nameAsString]}\")"
        })
        mixins.retire(project, "create.mixins.json", "accessor.LevelRendererAccessor")
        return true
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled || unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null) != RENDERER) return emptyList()
        val body = unit.getType(0).getMethodsByName("shouldCullItem").single().body.orElseThrow()
        require(body.getStatement(1).toString() ==
            "LevelRendererAccessor accessor = (LevelRendererAccessor) Minecraft.getInstance().levelRenderer;")
        require(body.getStatement(2).toString() ==
            "Frustum frustum = accessor.create\$getCapturedFrustum() != null ? accessor.create\$getCapturedFrustum() : accessor.create\$getCullingFrustum();")
        val imported = unit.imports.single { it.nameAsString == ACCESSOR }
        return listOf({
            body.setStatement(1, StaticJavaParser.parseStatement("var camera = Minecraft.getInstance().gameRenderer.getMainCamera();"))
            body.setStatement(2, StaticJavaParser.parseStatement(
                "Frustum frustum = camera.getCapturedFrustum() != null ? camera.getCapturedFrustum() : camera.getCullFrustum();"
            ))
            check(imported.remove())
        })
    }

    private companion object {
        const val ACCESSOR = "com.simibubi.create.foundation.mixin.accessor.LevelRendererAccessor"
        const val RENDERER = "com.simibubi.create.foundation.blockEntity.renderer.SafeBlockEntityRenderer"
    }
}
