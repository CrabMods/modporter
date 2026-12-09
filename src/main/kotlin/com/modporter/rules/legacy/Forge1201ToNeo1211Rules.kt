package com.modporter.rules.legacy

import com.modporter.core.pipeline.Pass
import com.modporter.core.transforms.ast.AstTransformPass
import com.modporter.core.transforms.build.BuildSystemPass
import com.modporter.core.transforms.structural.LegacyMigrationInventoryPrepass
import com.modporter.core.transforms.structural.LegacySourceContractsPass
import com.modporter.core.transforms.structural.StructuralRefactorPass
import com.modporter.core.transforms.text.TextReplacementPass
import com.modporter.mapping.MappingDatabase
import com.modporter.registry.PipelineOptions
import com.modporter.resources.ModMetadataCreditPass
import com.modporter.resources.ResourceMigrationPass
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePacks

/** Preserves the accepted pass ordering and shared prepass/build lifetime of the old route. */
internal object Forge1201ToNeo1211Rules {
    fun create(database: MappingDatabase, context: MigrationContext, options: PipelineOptions): List<Pass> {
        val prefix = requireNotNull(RulePacks.descriptor("forge1201-neoforge1211").mappingsPrefix)
        val build = BuildSystemPass(
            offlineMode = options.offline || !options.resolveDeps,
            mappingsPrefix = prefix,
            targetProfile = context.target,
            portCandidates = options.portCandidates
        )
        return listOf(
            LegacyMigrationInventoryPrepass(build),
            LegacySourceContractsPass(),
            TextReplacementPass(database),
            AstTransformPass(database),
            StructuralRefactorPass(),
            build,
            ModMetadataCreditPass(options.addToolCredit, options.toolCreditName, options.toolCreditUrl),
            ResourceMigrationPass(database, targetProfile = context.target)
        )
    }
}
