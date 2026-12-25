package com.modporter.rules.forge1165to1122

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/**
 * Rule pack migrating Forge 1.16.5 (36.2.42, MCP snapshot_20210309-1.16.5, Gradle 6.8.3 / FG4)
 * source projects back to Forge 1.12.2 (14.23.5.2860, MCP stable_39-1.12, Gradle 4.9 / FG3).
 */
class Forge1165To1122RulePackProvider : RulePackProvider {
    override val id = "forge1165-forge1122"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(
            context.route.id == "forge-1.16.5-to-forge-1.12.2" &&
                context.route.from == "forge@1.16.5" &&
                context.route.to == "forge@1.12.2" &&
                context.allowExperimental
        ) {
            "Forge1165To1122RulePackProvider requires --experimental on forge@1.16.5 -> forge@1.12.2"
        }
        return listOf(
            Forge1165To1122GradleBuildPass(),
            Forge1165To1122MetadataPass(),
            Forge1165To1122TypedApiPass(),
            Forge1165To1122ResourcePass(),
        )
    }
}
