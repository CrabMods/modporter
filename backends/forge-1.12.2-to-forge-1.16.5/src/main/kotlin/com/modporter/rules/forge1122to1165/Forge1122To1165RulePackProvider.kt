package com.modporter.rules.forge1122to1165

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

class Forge1122To1165RulePackProvider : RulePackProvider {
    override val id = "forge1122-forge1165"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.route.id == "forge-1.12.2-to-forge-1.16.5" && context.allowExperimental)
        return listOf(Forge1122StatePropertiesPass(), Forge1122NbtCompoundPass(), Forge1122ResourceLocationPass(), Forge1122EntityPositionPass(), Forge1122TextureCompatibilityPass())
    }
}
