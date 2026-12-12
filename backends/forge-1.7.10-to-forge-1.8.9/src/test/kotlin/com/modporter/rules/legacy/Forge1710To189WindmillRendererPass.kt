package com.modporter.rules.legacy

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.Path

internal class Forge1710To189WindmillRendererPass : Pass {
    override val name = "RF Windmills original rotor renderer"
    override val order = 180
    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(project: Path, apply: Boolean): PassResult {
        val java = project.resolve("src/main/java/com/piepenguin/rfwindmill")
        if (!Files.isRegularFile(java.resolve("RFWindmill.java"))) return PassResult(name, emptyList(), emptyList())
        val renderer = java.resolve("tileentities/RenderTileEntityRotorBlock.java")
        val model = project.resolve("src/main/resources/assets/rfwindmill/models/RotorBlockModel.obj")
        if (!Files.isRegularFile(renderer) || !Files.isRegularFile(model)) {
            return PassResult(name, emptyList(), listOf("Missing pinned RF rotor renderer or original model"))
        }
        return try {
            val original = Files.readString(renderer)
            val adapted = Forge1710To189WindmillRenderer.rewrite(original, Files.readAllBytes(model))
            if (adapted == original) return PassResult(name, emptyList(), emptyList())
            if (apply) Files.writeString(renderer, adapted)
            PassResult(name, listOf(Change(project.relativize(renderer), 18, "Translate original rotor TESR/mesh",
                "AdvancedModelLoader OBJ / 5-argument legacy callback",
                "Exact 288 original OBJ vertices / Forge 1.8.9 WorldRenderer / 6-argument native callback",
                Confidence.HIGH, "forge1710-forge189-rf-original-rotor-renderer")), emptyList())
        } catch (e: IllegalArgumentException) {
            PassResult(name, emptyList(), listOf(e.message ?: "Unexpected RF rotor renderer input"))
        }
    }
}
