package com.modporter.rules

import com.modporter.compat.biomeoccurrence.provenance.NativeBiomeProjectOptIn
import com.modporter.compat.biomeoccurrence.provenance.NativeBiomeProjectSession
import com.modporter.routes.MigrationContext

/**
 * Optional second-stage native acceptance capability of the same registered rule pack.
 * Ordinary source migration does not request it and cannot implicitly open operator evidence.
 */
interface NativeBiomeProjectRulePackProvider : RulePackProvider {
    fun prepareNativeBiomeProject(context: MigrationContext, approval: NativeBiomeProjectOptIn): NativeBiomeProjectSession
}
