package com.modporter.rules.legacy

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider
import java.nio.file.Files
import java.nio.file.Path

class Forge1710To189RulePackProvider : RulePackProvider {
    override val id = "forge1710-forge189"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> = listOf(
        Forge1710To189SupportedInputPass(),
        Forge1710To189WindmillApiPass(options.legacyApiInputs),
        Forge1710To189GradleBuildPass(),
        Forge1710To189FmlPass(),
        Forge1710To189WorldPositionsPass(),
        Forge1710To189TileEntitiesPass(),
        Forge1710To189BlockCallbacksPass(),
        Forge1710To189DirectionsPass(),
        Forge1710To189WindmillStatesPass(),
        Forge1710To189WindmillRendererPass(),
        Forge1710To189WindmillClientAssetsPass()
    )
}

private class Forge1710To189SupportedInputPass : ProjectScopedPass {
    override val name = "Forge 1.8.9 source support"
    override val order = 100
    override fun analyze(projectDir: Path): PassResult {
        val entrypoint = projectDir.resolve("src/main/java/com/piepenguin/rfwindmill/RFWindmill.java")
        val errors = if (Files.isRegularFile(entrypoint)) emptyList() else listOf(
            "Source does not match the implemented RF Windmills 0.7c project layout."
        )
        return PassResult(name, emptyList(), errors)
    }

    override fun apply(projectDir: Path) = analyze(projectDir)
    override fun finishProject(projectDir: Path) = Unit
}
