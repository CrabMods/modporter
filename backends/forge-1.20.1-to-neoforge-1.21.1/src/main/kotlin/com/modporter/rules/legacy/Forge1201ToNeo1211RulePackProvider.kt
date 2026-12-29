package com.modporter.rules.legacy

import com.modporter.core.pipeline.Pass
import com.modporter.core.transforms.DryRunSourceOverlay
import com.modporter.core.transforms.ast.AstTransformPass
import com.modporter.core.transforms.build.BuildSystemPass
import com.modporter.core.transforms.structural.LegacyMigrationInventoryPrepass
import com.modporter.core.transforms.structural.LegacySourceContractsPass
import com.modporter.core.transforms.structural.StructuralRefactorPass
import com.modporter.core.transforms.text.TextReplacementPass
import com.modporter.mapping.MappingDatabase
import com.modporter.registry.PipelineOptions
import com.modporter.resources.ResourceMigrationPass
import com.modporter.resources.BiomeMusicChoicesPass
import com.modporter.resources.BotanyPotRecipesPass
import com.modporter.resources.PatchouliBookDataPass
import java.nio.file.Path
import com.modporter.routes.MigrationContext
import com.modporter.rules.MappedRulePackProvider
import com.modporter.rules.RulePacks

/** Preserves the accepted pass ordering and shared prepass/build lifetime of the old route. */
internal class Forge1201ToNeo1211RulePackProvider : MappedRulePackProvider {
    override val id = "forge1201-neoforge1211"

    override fun create(context: MigrationContext, options: PipelineOptions, mappings: MappingDatabase?): List<Pass> {
        val prefix = requireNotNull(RulePacks.descriptor(id).mappingsPrefix)
        val database = mappings ?: MappingDatabase.load(prefix)
        val build = BuildSystemPass(
            offlineMode = options.offline || !options.resolveDeps,
            mappingsPrefix = prefix,
            targetProfile = context.target,
            portCandidates = options.portCandidates
        )
        val choices = System.getenv("MODPORTER_BIOME_MUSIC_CHOICES")?.takeIf { it.isNotBlank() }
        val dryRunOverlay = DryRunSourceOverlay()
        val resources = ResourceMigrationPass(
            database,
            options.addToolCredit,
            options.toolCreditName,
            options.toolCreditUrl,
            targetProfile = context.target
        ).also { it.dryRunOverlay = dryRunOverlay }
        return listOfNotNull(
            LegacyMigrationInventoryPrepass(build, dryRunOverlay, resources::preflightResourceRootSymlinks),
            LegacySourceContractsPass(),
            TextReplacementPass(database, dryRunOverlay),
            AstTransformPass(database, dryRunOverlay),
            StructuralRefactorPass(dryRunOverlay),
            BotanyPotRecipesPass(),
            PatchouliBookDataPass(),
            build,
            choices?.let { BiomeMusicChoicesPass(Path.of(it)) },
            resources
        )
    }
}
